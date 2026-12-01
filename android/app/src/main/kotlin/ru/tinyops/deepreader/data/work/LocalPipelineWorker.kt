package ru.tinyops.deepreader.data.work

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.jsoup.parser.Parser
import ru.tinyops.deepreader.core.enrich.KnownVocabulary
import ru.tinyops.deepreader.core.enrich.TokenSpan
import ru.tinyops.deepreader.core.enrich.botWallSignaturesOrDefault
import ru.tinyops.deepreader.core.enrich.chunkSpans
import ru.tinyops.deepreader.core.enrich.detectBotWall
import ru.tinyops.deepreader.core.enrich.expandSpansToSentences
import ru.tinyops.deepreader.core.enrich.mergeEnrichment
import ru.tinyops.deepreader.core.enrich.sanitizeEnrichment
import ru.tinyops.deepreader.core.enrich.sentenceCoverage
import ru.tinyops.deepreader.core.enrich.spanCovered
import ru.tinyops.deepreader.core.enrich.uncoveredSpans
import ru.tinyops.deepreader.core.ingest.UrlNormalizer
import ru.tinyops.deepreader.core.lemma.EnglishLemmatizer
import ru.tinyops.deepreader.core.model.ArticleStatus
import ru.tinyops.deepreader.core.model.ContentFormat
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.ExtractArticleRequest
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.tokenize.Tokenizer
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.decodeImportPayload
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.images.ArticleImagePrefetcher
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.local.ChatError
import ru.tinyops.deepreader.data.local.CompletionResult
import ru.tinyops.deepreader.data.local.ExtractedArticle
import ru.tinyops.deepreader.data.local.ExtractionError
import ru.tinyops.deepreader.data.local.LocalExtractorRouter
import ru.tinyops.deepreader.data.log.AppLog
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.DevicePrefs
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.data.repo.OutboxWriter
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.truncateRawResponse
import ru.tinyops.deepreader.telemetry.SentryReporter
import ru.tinyops.deepreader.telemetry.TelemetryArea
import ru.tinyops.deepreader.telemetry.reportFailure

/**
 * Runs the on-device fetch and enrichment pipeline for the queued articles.
 *
 * The worker is the local counterpart of the server pipeline: it extracts the
 * content, cleans it, tokenizes and lemmatizes it, then annotates it chunk by
 * chunk. Every completed chunk is committed to Room, so a cancelled or
 * interrupted run resumes from the first unannotated chunk instead of spending
 * tokens again on the work that already landed.
 *
 * The run is promoted to a foreground data-sync service while it works, which
 * keeps a multi-minute enrichment alive through Doze and background limits.
 * Foreground promotion is best effort: when the system refuses it, the pipeline
 * continues as a normal background job.
 */
@Suppress("TooManyFunctions", "LargeClass", "LongParameterList")
@HiltWorker
class LocalPipelineWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val database: DeepReaderDatabase,
    private val extractor: LocalExtractorRouter,
    private val chat: ChatCompletionsClient,
    private val settingsRepository: SettingsRepository,
    private val prefs: DevicePrefsStore,
    private val imagePrefetcher: ArticleImagePrefetcher,
    private val scheduler: LocalPipelineScheduler,
    private val notifications: LocalPipelineNotifications,
    private val api: DeepReaderApi,
    private val authStore: EncryptedAuthStore,
    private val outboxWriter: OutboxWriter,
    private val telemetry: SentryReporter
) : CoroutineWorker(appContext, params) {
    @Suppress("TooGenericExceptionCaught")
    override suspend fun doWork(): ListenableWorker.Result = try {
        processPendingArticles()
        ListenableWorker.Result.success()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        // The article states stay resumable, so a retry continues where this run stopped.
        telemetry.reportFailure(TAG, TelemetryArea.WORK, EVENT_RUN, error)
        ListenableWorker.Result.retry()
    }

    private suspend fun processPendingArticles() {
        val localMode = authStore.isLocalMode()
        val pending = if (localMode) {
            database.articleMetaDao().getPendingWork()
        } else {
            database.articleMetaDao().getLocalPipelineWork()
        }
        if (pending.isEmpty()) return

        val ordered = pending.sortedWith(
            compareByDescending<ArticleMetaEntity> { it.pinned }.thenBy { it.createdAt }
        )
        for (article in ordered) {
            if (isStopped) return
            processArticle(article)
        }
        if (!isStopped) {
            if (localMode && database.articleMetaDao().hasPendingWork()) {
                scheduler.schedulePipelineContinuation()
            } else if (!localMode && hasUnqueuedLocalPipelineWork()) {
                scheduler.schedulePipelineContinuation()
            }
        }
    }

    /**
     * Whether a server-mode article still needs a pipeline stage on this device.
     *
     * An article whose upload is already queued is left to the outbox: the row
     * keeps its local pipeline marker until the server confirms the import, so
     * counting it here would schedule runs that can do nothing.
     */
    private suspend fun hasUnqueuedLocalPipelineWork(): Boolean {
        val queuedImports = database.outboxDao().getByKind(OutboxKind.IMPORT_ARTICLE)
            .mapNotNull { entry -> runCatching { entry.decodeImportPayload().articleId }.getOrNull() }
            .toSet()
        return database.articleMetaDao().getLocalPipelineWork().any { it.id !in queuedImports }
    }

    private suspend fun processArticle(article: ArticleMetaEntity) {
        val current = database.articleMetaDao().getById(article.id) ?: return
        AppLog.debug(TAG, "Processing article ${article.id} with status ${current.status}")
        if (!authStore.isLocalMode()) {
            val fetchOnlyUploaded = current.localPipeline == LocalPipelineMode.FETCH &&
                current.status in listOf(ArticleStatus.FETCHED, ArticleStatus.ENRICHING, ArticleStatus.ENRICHED)
            when {
                !LocalPipelineMode.isSet(current.localPipeline) -> return
                fetchOnlyUploaded -> {
                    ensureImport(current.id, enriched = false)
                    return
                }
                current.status == ArticleStatus.ENRICHED -> {
                    ensureImport(current.id, enriched = true)
                    return
                }
            }
        }
        when {
            current.status == ArticleStatus.QUEUED || current.status == ArticleStatus.FETCHING ->
                runFetchStage(current)
            current.status == ArticleStatus.TOPUP_QUEUED ||
                (current.status == ArticleStatus.ENRICHING && current.retryStage == ArticleStatus.TOPUP_QUEUED) ->
                runTopUpStage(current)
            current.status == ArticleStatus.FETCHED || current.status == ArticleStatus.ENRICHING ->
                runEnrichStage(current)
        }
    }

    // ---------------------------------------------------------------------
    // Fetch stage
    // ---------------------------------------------------------------------

    private suspend fun runFetchStage(article: ArticleMetaEntity) {
        val settings = currentSettings()
        val devicePrefs = prefs.current()
        updateStatus(article.id, ArticleStatus.FETCHING)
        updateStage(article.id, LocalPipelineStages.FETCHING)

        val extracted = fetchWithRetries(
            article = article,
            maxRetries = devicePrefs.localMaxRetries,
            remote = article.localPipeline == LocalPipelineMode.ENRICH
        ) ?: return
        val isComments = extracted.sourceType == SourceType.COMMENTS
        if (!isComments) {
            val reason = detectBotWall(
                extracted.title,
                extracted.text,
                botWallSignaturesOrDefault(settings.botWallSignatures)
            )
            if (reason.isNotEmpty()) {
                failArticle(
                    article.id,
                    ArticleStatus.BLOCKED,
                    IllegalStateException("Content blocked by bot-verification or captcha: $reason")
                )
                return
            }
        }

        val text = if (isComments) {
            extracted.text
        } else {
            Parser.unescapeEntities(extracted.text, false)
        }
        val title = if (isComments) {
            extracted.title
        } else {
            Parser.unescapeEntities(extracted.title, false)
        }
        val author = Parser.unescapeEntities(extracted.author, false)
        val normalizeOnDevice = authStore.isLocalMode() || article.localPipeline != LocalPipelineMode.FETCH
        val normalized = if (isComments || !devicePrefs.localNormalizeEnabled || !normalizeOnDevice) {
            text
        } else {
            updateStage(article.id, LocalPipelineStages.NORMALIZING)
            normalizeWithRetries(title, text, settings, devicePrefs.localMaxRetries)
        }

        val tokens = tokenize(normalized)
        val canonicalUrl = extracted.canonicalUrl.ifBlank { article.sourceUrl }
        val saved = saveFetchedContent(article.id, extracted, canonicalUrl, title, author, normalized, tokens)
        if (!saved) return
        prefetchImages(normalized, extracted.contentFormat)
        if (!authStore.isLocalMode() && article.localPipeline == LocalPipelineMode.FETCH) {
            ensureImport(article.id, enriched = false)
            return
        }
        val fetched = database.articleMetaDao().getById(article.id) ?: return
        runEnrichStage(fetched)
    }

    private suspend fun fetchWithRetries(
        article: ArticleMetaEntity,
        maxRetries: Int,
        remote: Boolean
    ): ExtractedArticle? {
        var lastError: ExtractionError? = null
        for (attempt in 0..maxRetries.coerceAtLeast(0)) {
            ensureActive()
            if (attempt > 0) delay(backoffMillis(attempt))
            try {
                return if (remote) remoteOrLocalExtract(article.sourceUrl) else extractor.extract(article.sourceUrl)
            } catch (error: ExtractionError) {
                if (!error.retryable) {
                    failArticle(article.id, ArticleStatus.FETCH_FAILED, error)
                    return null
                }
                lastError = error
            }
        }
        failArticle(
            article.id,
            ArticleStatus.FETCH_FAILED,
            lastError ?: IllegalStateException("Article could not be fetched")
        )
        return null
    }

    /**
     * Uses the server extractor and falls back to the on-device one when the
     * server is unreachable or has no extract endpoint.
     */
    private suspend fun remoteOrLocalExtract(url: String): ExtractedArticle = try {
        safeApiCall { api.extractArticle(ExtractArticleRequest(url = url)) }.toExtractedArticle(url)
    } catch (error: ApiError) {
        when (error) {
            is ApiError.OfflineError,
            is ApiError.RateLimitedError,
            is ApiError.ServerError -> extractor.extract(url)
            is ApiError.ClientError -> {
                if (error.status == HTTP_NOT_FOUND || error.status == HTTP_METHOD_NOT_ALLOWED) {
                    extractor.extract(url)
                } else {
                    throw ExtractionError.PermanentError(error.message.orEmpty(), error)
                }
            }
            is ApiError.UnauthorizedError -> extractor.extract(url)
        }
    }

    private fun ru.tinyops.deepreader.core.model.ExtractArticleResponse.toExtractedArticle(
        url: String
    ): ExtractedArticle {
        if (text.isBlank()) throw ExtractionError.PermanentError("The page has no readable content")
        return ExtractedArticle(
            title = title,
            author = author,
            lang = lang,
            canonicalUrl = canonicalUrl.ifBlank { url },
            text = text,
            contentFormat = contentFormat.ifBlank { ContentFormat.PLAIN },
            sourceType = sourceType.ifBlank { SourceType.ARTICLE }
        )
    }

    private suspend fun normalizeWithRetries(title: String, text: String, settings: Settings, maxRetries: Int): String {
        if (text.isBlank()) return text
        for (attempt in 0..maxRetries.coerceAtLeast(0)) {
            ensureActive()
            if (attempt > 0) delay(backoffMillis(attempt))
            try {
                return chat.normalize(title, text, settings).value
            } catch (error: ChatError) {
                if (!error.retryable) {
                    AppLog.warn(TAG, "Normalization skipped (${error.javaClass.simpleName})")
                    return text
                }
            }
        }
        AppLog.warn(TAG, "Normalization skipped after retries were exhausted")
        return text
    }

    /** Saves the extracted body, returning false when the article was deleted meanwhile. */
    private suspend fun saveFetchedContent(
        articleId: String,
        extracted: ExtractedArticle,
        canonicalUrl: String,
        title: String,
        author: String,
        text: String,
        tokens: List<Token>
    ): Boolean = database.withTransaction {
        val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction false
        val version = meta.enrichmentVersion.takeIf { it > 0 } ?: PipelineDefaults.ENRICHMENT_VERSION
        val existing = database.articlePayloadDao().getById(articleId)
            ?.takeIf { it.enrichmentVersion == version && it.originalText == text }
        val coverage = existing?.enrichmentCoverage ?: 0.0
        val timestamp = nowIsoTimestamp()
        database.articleMetaDao().upsert(
            meta.copy(
                sourceUrl = canonicalUrl,
                title = title,
                author = author,
                sourceDomain = sourceDomainOf(canonicalUrl),
                sourceType = extracted.sourceType,
                status = ArticleStatus.FETCHED,
                tokenCount = tokens.size,
                enrichmentVersion = version,
                enrichmentCoverage = coverage,
                progressStage = "",
                error = "",
                rawResponse = "",
                urlHash = meta.urlHash.ifBlank { urlHashOf(canonicalUrl) },
                updatedAt = timestamp,
                retryStage = ""
            )
        )
        database.articlePayloadDao().upsert(
            ArticlePayloadEntity(
                id = articleId,
                status = ArticleStatus.FETCHED,
                title = title,
                author = author,
                lang = extracted.lang,
                originalText = text,
                contentFormat = extracted.contentFormat,
                sourceType = extracted.sourceType,
                summary = meta.summary,
                tokens = tokens,
                enrichment = existing?.enrichment,
                enrichmentVersion = version,
                enrichmentCoverage = coverage,
                llmModel = meta.llmModel,
                progressStage = "",
                syncedUpdatedAt = "",
                completedSpansJson = existing?.completedSpansJson.orEmpty()
            )
        )
        true
    }

    private suspend fun prefetchImages(text: String, contentFormat: String) {
        if (contentFormat != ContentFormat.MARKDOWN) return
        try {
            imagePrefetcher.prefetchForArticle(text, contentFormat)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Prefetching is best effort and never fails article processing.
            AppLog.debug(TAG, "Image prefetch failed")
        }
    }

    private suspend fun tokenize(text: String): List<Token> = withContext(Dispatchers.IO) {
        EnglishLemmatizer.annotate(Tokenizer.tokenize(text))
    }

    // ---------------------------------------------------------------------
    // Enrich stage
    // ---------------------------------------------------------------------

    private suspend fun runEnrichStage(article: ArticleMetaEntity) {
        val payload = database.articlePayloadDao().getById(article.id)
        val canRefetch = article.sourceUrl.isNotBlank() && article.sourceType != SourceType.AUDIO
        if (payload == null || (payload.originalText.isBlank() && canRefetch)) {
            restartFromFetch(article)
            return
        }

        val settings = currentSettings()
        val devicePrefs = prefs.current()
        updateStatus(article.id, ArticleStatus.ENRICHING, retryStage = "")
        val known = loadKnownVocabulary(settings)
        val summary = ensureSummary(article, payload, settings, devicePrefs.localMaxRetries)
        val existing = payload.enrichment ?: Enrichment()
        val chunks = chunkSpans(payload.originalText, payload.tokens, chunkTokens(settings, devicePrefs))
        if (chunks.isEmpty()) {
            finishEnriched(article.id, existing, summary, lastModel = "", tokenCount = payload.tokens.size)
            return
        }

        val outcome = enrichChunks(
            article = article,
            payload = payload,
            summary = summary,
            chunks = chunks,
            existing = existing,
            known = known,
            settings = settings,
            maxRetries = devicePrefs.localMaxRetries
        )
        val failure = outcome.failure
        if (failure != null) {
            failArticle(article.id, ArticleStatus.ENRICH_FAILED, failure)
            return
        }
        finishEnriched(article.id, outcome.enrichment, summary, outcome.model, payload.tokens.size)
    }

    @Suppress("LongParameterList")
    private suspend fun enrichChunks(
        article: ArticleMetaEntity,
        payload: ArticlePayloadEntity,
        summary: String,
        chunks: List<TokenSpan>,
        existing: Enrichment,
        known: KnownVocabulary?,
        settings: Settings,
        maxRetries: Int
    ): ChunkOutcome {
        var running = existing
        var completedSpans = decodeCompletedSpans(payload.completedSpansJson)
        var model = ""
        var failure: ChatError? = null
        var done = chunks.count { isChunkCompleted(running, completedSpans, it) }
        updateStage(article.id, LocalPipelineStages.translating(done, chunks.size))

        val pendingChunks = chunks.filterNot { isChunkCompleted(running, completedSpans, it) }
        for (span in pendingChunks) {
            ensureActive()
            val addition = try {
                enrichSpansWithRetries(payload, summary, listOf(span), known, settings, maxRetries)
            } catch (error: ChatError) {
                failure = error
                break
            }
            running = mergeEnrichment(
                running,
                sanitizeEnrichment(addition.value, payload.tokens, known)
            )
            completedSpans = completedSpans + span
            model = addition.model
            done++
            saveProgress(article.id, running, completedSpans, payload.tokens.size)
            updateStage(article.id, LocalPipelineStages.translating(done, chunks.size))
        }
        return ChunkOutcome(running, model, failure)
    }

    private suspend fun ensureSummary(
        article: ArticleMetaEntity,
        payload: ArticlePayloadEntity,
        settings: Settings,
        maxRetries: Int
    ): String {
        val existingSummary = payload.summary.ifBlank { article.summary }
        if (settings.skipSummary || existingSummary.isNotBlank()) return existingSummary
        if (payload.originalText.isBlank()) return ""
        updateStage(article.id, LocalPipelineStages.SUMMARIZING)
        for (attempt in 0..maxRetries.coerceAtLeast(0)) {
            ensureActive()
            if (attempt > 0) delay(backoffMillis(attempt))
            try {
                val summary = chat.summarize(payload.title, payload.originalText, settings).value
                if (summary.isNotBlank()) saveSummary(article.id, summary)
                return summary
            } catch (error: ChatError) {
                if (!error.retryable) {
                    AppLog.warn(TAG, "Summary skipped (${error.javaClass.simpleName})")
                    return ""
                }
            }
        }
        AppLog.warn(TAG, "Summary skipped after retries were exhausted")
        return ""
    }

    private suspend fun enrichSpansWithRetries(
        payload: ArticlePayloadEntity,
        summary: String,
        spans: List<TokenSpan>,
        known: KnownVocabulary?,
        settings: Settings,
        maxRetries: Int
    ): CompletionResult<Enrichment> {
        var lastError: ChatError? = null
        for (attempt in 0..maxRetries.coerceAtLeast(0)) {
            ensureActive()
            if (attempt > 0) delay(backoffMillis(attempt))
            try {
                return chat.enrichSpans(
                    title = payload.title,
                    summary = summary,
                    tokens = payload.tokens,
                    spans = spans,
                    settings = settings,
                    knownTerms = known?.narrowForTokens(tokensInSpans(payload.tokens, spans)).orEmpty(),
                    enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION
                )
            } catch (error: ChatError) {
                if (!error.retryable) throw error
                lastError = error
            }
        }
        throw lastError ?: error("Article could not be enriched")
    }

    private suspend fun saveProgress(
        articleId: String,
        enrichment: Enrichment,
        completedSpans: Set<TokenSpan>,
        tokenCount: Int
    ) {
        val coverage = sentenceCoverage(enrichment, tokenCount)
        val encodedSpans = encodeCompletedSpans(completedSpans)
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(
                meta.copy(enrichmentCoverage = coverage, updatedAt = nowIsoTimestamp())
            )
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            database.articlePayloadDao().upsert(
                payload.copy(
                    status = ArticleStatus.ENRICHING,
                    enrichment = enrichment,
                    enrichmentCoverage = coverage,
                    completedSpansJson = encodedSpans
                )
            )
        }
    }

    private suspend fun saveTopUpProgress(articleId: String, enrichment: Enrichment, tokenCount: Int) {
        val coverage = sentenceCoverage(enrichment, tokenCount)
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(
                meta.copy(enrichmentCoverage = coverage, updatedAt = nowIsoTimestamp())
            )
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            database.articlePayloadDao().upsert(
                payload.copy(
                    status = ArticleStatus.ENRICHING,
                    enrichment = enrichment,
                    enrichmentCoverage = coverage
                )
            )
        }
    }

    private suspend fun saveSummary(articleId: String, summary: String) {
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(meta.copy(summary = summary, updatedAt = nowIsoTimestamp()))
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            database.articlePayloadDao().upsert(payload.copy(summary = summary))
        }
    }

    private suspend fun finishEnriched(
        articleId: String,
        enrichment: Enrichment,
        summary: String,
        lastModel: String,
        tokenCount: Int
    ) {
        val coverage = sentenceCoverage(enrichment, tokenCount)
        val timestamp = nowIsoTimestamp()
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            val model = lastModel.ifBlank { meta.llmModel }
            val finalSummary = summary.ifBlank { meta.summary }
            database.articleMetaDao().upsert(
                meta.copy(
                    status = ArticleStatus.ENRICHED,
                    enrichedAt = timestamp,
                    enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
                    enrichmentCoverage = coverage,
                    summary = finalSummary,
                    llmModel = model,
                    progressStage = "",
                    error = "",
                    rawResponse = "",
                    updatedAt = timestamp,
                    retryStage = ""
                )
            )
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            database.articlePayloadDao().upsert(
                payload.copy(
                    status = ArticleStatus.ENRICHED,
                    summary = finalSummary,
                    enrichment = enrichment,
                    enrichmentVersion = PipelineDefaults.ENRICHMENT_VERSION,
                    enrichmentCoverage = coverage,
                    llmModel = model,
                    progressStage = "",
                    syncedUpdatedAt = timestamp,
                    completedSpansJson = ""
                )
            )
        }
        if (!authStore.isLocalMode()) ensureImport(articleId, enriched = true)
    }

    // ---------------------------------------------------------------------
    // Top-up stage
    // ---------------------------------------------------------------------

    private suspend fun runTopUpStage(article: ArticleMetaEntity) {
        val payload = database.articlePayloadDao().getById(article.id)
        val canRefetch = article.sourceUrl.isNotBlank() && article.sourceType != SourceType.AUDIO
        if (payload == null || (payload.originalText.isBlank() && canRefetch)) {
            restartFromFetch(article)
            return
        }

        val settings = currentSettings()
        val devicePrefs = prefs.current()
        val existing = payload.enrichment ?: Enrichment()
        updateStatus(article.id, ArticleStatus.ENRICHING, retryStage = ArticleStatus.TOPUP_QUEUED)
        val gaps = uncoveredSpans(existing, payload.tokens.size)
        if (gaps.isEmpty()) {
            finishEnriched(article.id, existing, payload.summary, lastModel = "", tokenCount = payload.tokens.size)
            return
        }

        updateStage(article.id, LocalPipelineStages.FILLING_GAPS)
        val spans = expandSpansToSentences(payload.originalText, payload.tokens, gaps)
        val batches = batchSpans(spans, chunkTokens(settings, devicePrefs))
        val known = loadKnownVocabulary(settings)
        var running = existing
        var lastModel = ""
        for (batch in batches) {
            ensureActive()
            val addition = try {
                enrichSpansWithRetries(payload, payload.summary, batch, known, settings, devicePrefs.localMaxRetries)
            } catch (error: ChatError) {
                failArticle(article.id, ArticleStatus.ENRICH_FAILED, error)
                return
            }
            running = mergeEnrichment(running, sanitizeEnrichment(addition.value, payload.tokens, known))
            lastModel = addition.model
            if (batches.size > 1) {
                saveTopUpProgress(article.id, running, payload.tokens.size)
            }
        }
        finishEnriched(article.id, running, payload.summary, lastModel, payload.tokens.size)
    }

    // ---------------------------------------------------------------------
    // Shared helpers
    // ---------------------------------------------------------------------

    /**
     * Queues the upload of a locally handled stage exactly once.
     *
     * Fetch-only rows upload their fetched text for the server to enrich;
     * rows that enrich on the device upload the finished article.
     */
    private suspend fun ensureImport(articleId: String, enriched: Boolean) {
        if (authStore.isLocalMode()) return
        val meta = database.articleMetaDao().getById(articleId) ?: return
        if (!LocalPipelineMode.isSet(meta.localPipeline)) return
        if (enriched && !LocalPipelineMode.enrichesOnDevice(meta.localPipeline)) return
        if (!enriched && meta.localPipeline != LocalPipelineMode.FETCH) return
        if (hasImportEntry(articleId)) return
        outboxWriter.insertOnly(
            OutboxKind.IMPORT_ARTICLE,
            OutboxPayload.ImportArticle(articleId = articleId, enriched = enriched)
        )
        outboxWriter.scheduleDrain()
    }

    private suspend fun hasImportEntry(articleId: String): Boolean =
        database.outboxDao().getByKind(OutboxKind.IMPORT_ARTICLE).any { entry ->
            runCatching { entry.decodeImportPayload().articleId == articleId }.getOrDefault(false)
        }

    /** Sends an article with no stored body back through the fetch stage. */
    private suspend fun restartFromFetch(article: ArticleMetaEntity) {
        if (article.sourceUrl.isBlank() || article.sourceType == SourceType.AUDIO) {
            failArticle(
                article.id,
                ArticleStatus.FETCH_FAILED,
                IllegalStateException("Article content is missing and cannot be fetched again")
            )
            return
        }
        updateStatus(article.id, ArticleStatus.QUEUED, retryStage = "")
        val queued = database.articleMetaDao().getById(article.id) ?: return
        runFetchStage(queued)
    }

    private suspend fun updateStatus(articleId: String, status: String, retryStage: String? = null) {
        val timestamp = nowIsoTimestamp()
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(
                meta.copy(
                    status = status,
                    error = "",
                    rawResponse = "",
                    updatedAt = timestamp,
                    retryStage = retryStage ?: meta.retryStage
                )
            )
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            if (payload.status != status) {
                database.articlePayloadDao().upsert(payload.copy(status = status))
            }
        }
    }

    private suspend fun updateStage(articleId: String, stage: String) {
        val dao = database.articleMetaDao()
        val meta = dao.getById(articleId)
        if (meta != null && meta.progressStage != stage) {
            dao.upsert(meta.copy(progressStage = stage, updatedAt = nowIsoTimestamp()))
        }
        promoteToForeground(stage)
    }

    private suspend fun failArticle(articleId: String, status: String, error: Throwable) {
        val message = error.message.orEmpty().ifBlank { error.javaClass.simpleName }
        telemetry.reportFailure(
            TAG,
            TelemetryArea.WORK,
            EVENT_ARTICLE_FAILED,
            error,
            mapOf(KEY_STATUS to status) + httpStatusOf(error)
        )
        val raw = rawResponseOf(error)
        val timestamp = nowIsoTimestamp()
        database.withTransaction {
            val meta = database.articleMetaDao().getById(articleId) ?: return@withTransaction
            database.articleMetaDao().upsert(
                meta.copy(
                    status = status,
                    error = message,
                    rawResponse = raw,
                    progressStage = "",
                    updatedAt = timestamp
                )
            )
            val payload = database.articlePayloadDao().getById(articleId) ?: return@withTransaction
            database.articlePayloadDao().upsert(
                payload.copy(status = status, progressStage = "")
            )
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun promoteToForeground(stage: String) {
        try {
            setForeground(notifications.foregroundInfo(id, stage))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: ForegroundServiceStartNotAllowedException) {
            // The system refuses a foreground start from the background; the
            // pipeline continues as an ordinary constrained job.
        } catch (_: Exception) {
            // A notification that cannot be built must never fail processing.
        }
    }

    private suspend fun currentSettings(): Settings = settingsRepository.current() ?: SettingsDefaults.defaultSettings()

    private suspend fun loadKnownVocabulary(settings: Settings): KnownVocabulary? {
        if (!settings.vocabAssist) return null
        val entries = database.vocabDao().getAll().map { it.toModel() }
        return KnownVocabulary(entries, settings.targetLanguage)
    }

    private suspend fun ensureActive() {
        if (isStopped) throw CancellationException("Pipeline work was stopped")
        currentCoroutineContext().ensureActive()
    }

    private fun chunkTokens(settings: Settings, devicePrefs: DevicePrefs): Int =
        if (settings.chunkTokens > 0) settings.chunkTokens else devicePrefs.localChunkTokensDefault

    private fun sourceDomainOf(url: String): String = runCatching { UrlNormalizer.hostOf(url) }.getOrDefault("")

    private fun urlHashOf(url: String): String = runCatching {
        UrlNormalizer.urlHash(UrlNormalizer.normalizeUrl(url))
    }.getOrDefault("")

    /** HTTP status of a provider or server failure, when the cause chain carries one. */
    private fun httpStatusOf(error: Throwable): Map<String, Any> {
        var current: Throwable? = error
        while (current != null) {
            val failure = current
            val status = when (failure) {
                is ChatError.ApiError -> failure.statusCode
                is ApiError.UnauthorizedError -> HTTP_UNAUTHORIZED
                is ApiError.RateLimitedError -> HTTP_TOO_MANY_REQUESTS
                is ApiError.ClientError -> failure.status
                is ApiError.ServerError -> failure.status
                else -> null
            }
            if (status != null) return mapOf(KEY_HTTP_STATUS to status)
            current = failure.cause
        }
        return emptyMap()
    }

    private fun rawResponseOf(error: Throwable): String {
        val raw = when (error) {
            is ChatError.ApiError -> error.body
            is ChatError.DecodeError -> error.raw
            else -> ""
        }
        return truncateRawResponse(raw)
    }

    private fun backoffMillis(attempt: Int): Long {
        val multiplier = 1L shl (attempt - 1).coerceIn(0, MAX_BACKOFF_SHIFT)
        return (BASE_BACKOFF_MILLIS * multiplier).coerceAtMost(MAX_BACKOFF_MILLIS)
    }

    private fun tokensInSpans(tokens: List<Token>, spans: List<TokenSpan>): List<Token> = spans.flatMap { span ->
        tokens.subList(span.startIndex, span.endIndex + 1)
    }

    private fun isChunkCompleted(enrichment: Enrichment, completedSpans: Set<TokenSpan>, span: TokenSpan): Boolean =
        span in completedSpans || spanCovered(enrichment, span)

    private fun batchSpans(spans: List<TokenSpan>, maxTokens: Int): List<List<TokenSpan>> {
        if (spans.size <= 1) return if (spans.isEmpty()) emptyList() else listOf(spans)
        val limit = maxTokens.coerceAtLeast(1)
        val batches = mutableListOf<List<TokenSpan>>()
        var current = mutableListOf<TokenSpan>()
        var currentTokens = 0
        for (span in spans) {
            if (current.isNotEmpty() && currentTokens + span.length > limit) {
                batches += current
                current = mutableListOf()
                currentTokens = 0
            }
            current += span
            currentTokens += span.length
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }

    private fun encodeCompletedSpans(spans: Set<TokenSpan>): String = DeepReaderJson.encodeToString(
        spans
            .sortedWith(compareBy<TokenSpan> { it.startIndex }.thenBy { it.endIndex })
            .map { StoredTokenSpan(it.startIndex, it.endIndex) }
    )

    private fun decodeCompletedSpans(raw: String): Set<TokenSpan> {
        if (raw.isBlank()) return emptySet()
        return runCatching {
            DeepReaderJson.decodeFromString<List<StoredTokenSpan>>(raw)
                .filter { it.startIndex <= it.endIndex }
                .mapTo(LinkedHashSet()) { TokenSpan(it.startIndex, it.endIndex) }
        }.getOrDefault(emptySet())
    }

    /** The enrichment and model of a run that processed some or all chunks. */
    private data class ChunkOutcome(
        val enrichment: Enrichment,
        val model: String,
        val failure: ChatError?
    )

    private companion object {
        const val TAG = "Pipeline"
        const val BASE_BACKOFF_MILLIS = 2_000L
        const val MAX_BACKOFF_MILLIS = 60_000L
        const val MAX_BACKOFF_SHIFT = 5
        const val HTTP_NOT_FOUND = 404
        const val HTTP_METHOD_NOT_ALLOWED = 405
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val EVENT_RUN = "pipeline_run"
        const val EVENT_ARTICLE_FAILED = "pipeline_article"
        const val KEY_STATUS = "status"
        const val KEY_HTTP_STATUS = "http_status"
    }
}

@Serializable
private data class StoredTokenSpan(
    @SerialName("start_index") val startIndex: Int,
    @SerialName("end_index") val endIndex: Int
)

/** User-facing pipeline stage labels, kept in step with the server pipeline. */
internal object LocalPipelineStages {
    const val FETCHING = "Fetching content"
    const val NORMALIZING = "Cleaning up content"
    const val SUMMARIZING = "Summarizing"
    const val FILLING_GAPS = "Filling in missing translation"

    fun translating(done: Int, total: Int): String = "Translating ($done/$total)"
}
