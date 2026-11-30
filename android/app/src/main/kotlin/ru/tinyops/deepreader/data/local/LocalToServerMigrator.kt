package ru.tinyops.deepreader.data.local

import androidx.room.withTransaction
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import ru.tinyops.deepreader.core.model.AddArticleRequest
import ru.tinyops.deepreader.core.model.AddTextRequest
import ru.tinyops.deepreader.core.model.ImportArticleRequest
import ru.tinyops.deepreader.core.model.LookupBatchRequest
import ru.tinyops.deepreader.core.model.LookupEvent
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.LookupSource
import ru.tinyops.deepreader.core.model.PinRequest
import ru.tinyops.deepreader.core.model.PutChatRequest
import ru.tinyops.deepreader.core.model.RequestLimits
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.SettingsPatch
import ru.tinyops.deepreader.core.model.SourceType
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.api.DeepReaderApi
import ru.tinyops.deepreader.data.api.ProgressUpdate
import ru.tinyops.deepreader.data.api.ThreadCollapseUpdate
import ru.tinyops.deepreader.data.api.safeApiCall
import ru.tinyops.deepreader.data.api.toApiError
import ru.tinyops.deepreader.data.db.ArticleChatEntity
import ru.tinyops.deepreader.data.db.ArticleMetaEntity
import ru.tinyops.deepreader.data.db.ArticlePayloadEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.ProgressEntity
import ru.tinyops.deepreader.data.db.SyncStateEntity
import ru.tinyops.deepreader.data.db.ThreadCollapseEntity
import ru.tinyops.deepreader.data.db.VocabEntryEntity
import ru.tinyops.deepreader.data.nowIsoTimestamp
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.repo.SettingsRepository
import ru.tinyops.deepreader.data.repo.TranscriptionQueueCleaner
import ru.tinyops.deepreader.data.sync.SyncEngine
import ru.tinyops.deepreader.data.work.LocalPipelineScheduler
import ru.tinyops.deepreader.data.work.SyncWorkScheduler

/** Uploads one local article to [api] and returns its canonical server id. */
fun interface ArticleUploadStrategy {
    /**
     * Resets state that is scoped to one migration run.
     *
     * The migrator calls this once before the first article, so a strategy may
     * remember what it learned about the server (for example a missing import
     * endpoint) across the articles of that run only.
     */
    fun beginMigration() = Unit

    suspend fun upload(api: DeepReaderApi, meta: ArticleMetaEntity, payload: ArticlePayloadEntity?): String
}

/**
 * Upload path for servers without the import endpoint: the server ingests the
 * address or the pasted text itself and enriches the article on its own.
 */
@Singleton
class ServerIngestUploadStrategy @Inject constructor() : ArticleUploadStrategy {
    override suspend fun upload(api: DeepReaderApi, meta: ArticleMetaEntity, payload: ArticlePayloadEntity?): String {
        val text = payload?.originalText.orEmpty()
        if (meta.sourceType == SourceType.AUDIO && text.isNotBlank()) {
            val response = safeApiCall {
                api.addArticleText(
                    AddTextRequest(
                        text = text,
                        title = meta.title,
                        url = meta.sourceUrl,
                        author = meta.author,
                        sourceType = meta.sourceType
                    )
                )
            }
            return response.id
        }
        if (meta.sourceUrl.isNotBlank()) {
            val response = safeApiCall { api.addArticle(AddArticleRequest(url = meta.sourceUrl)) }
            return response.id
        }
        require(text.isNotBlank()) { "Article ${meta.id} has neither an address nor stored text" }
        val response = safeApiCall {
            api.addArticleText(AddTextRequest(text = text, title = meta.title, url = ""))
        }
        return response.id
    }
}

/**
 * Uploads what the device already extracted and enriched through the import
 * endpoint, so the server neither fetches nor enriches the article again.
 *
 * An article without stored text or tokens, or one whose body would exceed the
 * transport limit, goes through [ingest] instead. A server that answers 404 or
 * 405 has no import endpoint, so the rest of the run uses [ingest] as well.
 */
@Singleton
class ImportUploadStrategy @Inject constructor(
    private val ingest: ServerIngestUploadStrategy
) : ArticleUploadStrategy {
    private var endpointSupported = true

    override fun beginMigration() {
        endpointSupported = true
    }

    override suspend fun upload(api: DeepReaderApi, meta: ArticleMetaEntity, payload: ArticlePayloadEntity?): String {
        val request = payload?.let { importRequest(meta, it) }
        if (!endpointSupported || request == null || importBodyBytes(request) > MAX_IMPORT_BODY_BYTES) {
            return ingest.upload(api, meta, payload)
        }
        val response = safeApiCall { api.importArticle(request) }
        return when (response.code()) {
            HTTP_CREATED, HTTP_OK -> response.body()?.id ?: emptyImportResponse(response.code())
            HTTP_NOT_FOUND, HTTP_METHOD_NOT_ALLOWED -> {
                endpointSupported = false
                ingest.upload(api, meta, payload)
            }
            HTTP_TOO_LARGE -> ingest.upload(api, meta, payload)
            else -> throw response.toApiError()
        }
    }
}

/** Builds the import body, or null when the local payload cannot seed one. */
internal fun importRequest(
    meta: ArticleMetaEntity,
    payload: ArticlePayloadEntity,
    id: String = "",
    includeEnrichment: Boolean = true
): ImportArticleRequest? {
    if (payload.originalText.isBlank() || payload.tokens.isEmpty()) return null
    val enrichment = payload.enrichment.takeIf { includeEnrichment }
    return ImportArticleRequest(
        id = id,
        sourceUrl = meta.sourceUrl,
        title = payload.title.ifBlank { meta.title },
        author = payload.author.ifBlank { meta.author },
        lang = payload.lang,
        sourceDomain = meta.sourceDomain,
        sourceType = payload.sourceType.ifBlank { SourceType.ARTICLE },
        contentFormat = payload.contentFormat,
        originalText = payload.originalText,
        tokens = payload.tokens,
        enrichment = enrichment,
        normalize = !includeEnrichment,
        enrichmentVersion = if (enrichment != null) payload.enrichmentVersion else 0,
        enrichmentCoverage = if (enrichment != null) payload.enrichmentCoverage else 0.0,
        summary = if (enrichment != null) payload.summary.ifBlank { meta.summary } else "",
        llmModel = if (enrichment != null) payload.llmModel.ifBlank { meta.llmModel } else "",
        pinned = meta.pinned,
        createdAt = meta.createdAt,
        enrichedAt = if (enrichment != null) meta.enrichedAt else null
    )
}

/** UTF-8 body size the import request produces once serialized. */
private fun importBodyBytes(request: ImportArticleRequest): Int =
    DeepReaderJson.encodeToString(request).toByteArray(Charsets.UTF_8).size

private fun emptyImportResponse(code: Int): Nothing = throw ApiError.ServerError(code, "empty import response")

/**
 * Moves a standalone library onto a server.
 *
 * Articles are re-created on the server and their local pin, reading progress,
 * and folded branches are replayed against the canonical server ids. Saved words
 * travel as idempotent lookup events, so a repeated run never double counts.
 * The local library is removed only after every upload step succeeded.
 */
@Suppress("LongParameterList")
@Singleton
class LocalToServerMigrator @Inject constructor(
    private val apiFactory: MigrationApiFactory,
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    private val settingsRepository: SettingsRepository,
    private val syncEngine: SyncEngine,
    private val syncWorkScheduler: SyncWorkScheduler,
    private val localPipelineScheduler: LocalPipelineScheduler,
    private val uploads: ArticleUploadStrategy,
    private val transcriptionCleaner: TranscriptionQueueCleaner = TranscriptionQueueCleaner { }
) {
    /** Outcome of a migration attempt. [finalized] is false when the switch did not happen. */
    data class Report(
        val articlesUploaded: Int = 0,
        val articlesFailed: Int = 0,
        val vocabEventsAccepted: Int = 0,
        val vocabFailed: Boolean = false,
        val settingsApplied: Boolean = false,
        val finalized: Boolean = false
    )

    /**
     * Uploads the whole local library, then switches the install to [session].
     *
     * A failed article leaves the install in standalone mode: nothing is deleted
     * from the device and a retry re-uses the server-side deduplication.
     */
    suspend fun merge(
        session: CandidateSession,
        overwriteServerSettings: Boolean,
        onProgress: (String) -> Unit
    ): Report {
        uploads.beginMigration()
        val api = apiFactory.create(session.serverUrl, session.authToken)
        val articles = database.articleMetaDao().getAll()
        val progress = database.progressDao().getAll().associateBy { it.articleId }
        val collapses = database.threadCollapseDao().getAll().associateBy { it.articleId }
        val chats = database.articleChatDao().getAll().associateBy { it.articleId }
        var uploaded = 0
        var failed = 0
        for ((index, meta) in articles.withIndex()) {
            onProgress("Uploading articles (${index + 1}/${articles.size})...")
            coroutineContext.ensureActive()
            val serverId = uploadOne(api, meta)
            val replayed = serverId != null && replayArticleState(
                api = api,
                serverId = serverId,
                meta = meta,
                progress = progress[meta.id],
                collapse = collapses[meta.id],
                chat = chats[meta.id]
            )
            if (!replayed) {
                failed++
            } else {
                uploaded++
            }
        }
        if (failed > 0) {
            return Report(articlesUploaded = uploaded, articlesFailed = failed)
        }
        val vocab = uploadVocabulary(api, onProgress)
        if (vocab.failed) {
            return Report(
                articlesUploaded = uploaded,
                vocabEventsAccepted = vocab.accepted,
                vocabFailed = true
            )
        }
        val settingsApplied = if (overwriteServerSettings) uploadSettings(api, onProgress) else false
        coroutineContext.ensureActive()
        finalizeSwitch(session, onProgress)
        return Report(
            articlesUploaded = uploaded,
            vocabEventsAccepted = vocab.accepted,
            settingsApplied = settingsApplied,
            finalized = true
        )
    }

    /** Discards the local library and starts from the server's own data. */
    suspend fun replaceWithServer(session: CandidateSession, onProgress: (String) -> Unit): Report {
        onProgress(FRESH_MESSAGE)
        localPipelineScheduler.cancelAllLocalWork()
        transcriptionCleaner.cancelAllAndClear()
        syncEngine.runExclusive {
            database.withTransaction {
                database.localStoreDao().deleteMissingArticles(emptyList())
                database.vocabDao().deleteByKeys(database.vocabDao().getAll().map { it.entryKey })
                database.pendingTranslationDao().clear()
                database.localLookupDedupeDao().clear()
                database.syncStateDao().upsert(SyncStateEntity())
                clearOutbox()
            }
            withContext(NonCancellable) {
                authStore.enterServerMode(session.serverUrl, session.authToken, session.username)
            }
        }
        startServerSync()
        return Report(finalized = true)
    }

    private suspend fun uploadOne(api: DeepReaderApi, meta: ArticleMetaEntity): String? = try {
        uploads.upload(api, meta, database.articlePayloadDao().getById(meta.id))
    } catch (error: CancellationException) {
        throw error
    } catch (_: ApiError) {
        null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private suspend fun replayArticleState(
        api: DeepReaderApi,
        serverId: String,
        meta: ArticleMetaEntity,
        progress: ProgressEntity?,
        collapse: ThreadCollapseEntity?,
        chat: ArticleChatEntity?
    ): Boolean = try {
        if (meta.pinned) safeApiCall { api.setPinned(serverId, PinRequest(pinned = true)) }
        if (progress != null) {
            safeApiCall {
                api.putProgress(
                    serverId,
                    ProgressUpdate(
                        position = progress.position,
                        isRead = progress.isRead,
                        updatedAt = progress.updatedAt
                    )
                )
            }
        }
        if (collapse != null && collapse.collapsed.isNotEmpty()) {
            safeApiCall {
                api.putCollapse(
                    serverId,
                    ThreadCollapseUpdate(collapsed = collapse.collapsed, updatedAt = collapse.updatedAt)
                )
            }
        }
        replayChatState(api, serverId, chat)
        true
    } catch (error: CancellationException) {
        throw error
    } catch (_: ApiError) {
        false
    } catch (_: IOException) {
        false
    }

    private suspend fun replayChatState(api: DeepReaderApi, serverId: String, chat: ArticleChatEntity?) {
        if (chat == null || chat.messages.isEmpty()) return
        try {
            safeApiCall {
                api.putChat(serverId, PutChatRequest(messages = chat.messages, updatedAt = chat.updatedAt))
            }
        } catch (error: ApiError.ClientError) {
            if (error.status != 404 && error.status != 405) throw error
        }
    }

    private suspend fun uploadVocabulary(api: DeepReaderApi, onProgress: (String) -> Unit): VocabUpload {
        val entries = database.vocabDao().getAll()
        if (entries.isEmpty()) return VocabUpload(accepted = 0, failed = false)
        onProgress(VOCAB_MESSAGE)
        val events = entries.flatMap { buildMigrationLookupEvents(it) }
        var accepted = 0
        for (batch in events.chunked(RequestLimits.MAX_LOOKUP_BATCH)) {
            coroutineContext.ensureActive()
            val response = try {
                api.saveLookups(LookupBatchRequest(events = batch))
            } catch (error: CancellationException) {
                throw error
            } catch (_: ApiError) {
                return VocabUpload(accepted = accepted, failed = true)
            } catch (_: IOException) {
                return VocabUpload(accepted = accepted, failed = true)
            }
            accepted += response.accepted
        }
        return VocabUpload(accepted = accepted, failed = false)
    }

    private suspend fun uploadSettings(api: DeepReaderApi, onProgress: (String) -> Unit): Boolean {
        val settings = settingsRepository.current() ?: return false
        onProgress(SETTINGS_MESSAGE)
        return try {
            api.patchSettings(settings.toMigrationPatch())
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: ApiError) {
            false
        } catch (_: IOException) {
            false
        }
    }

    private suspend fun finalizeSwitch(session: CandidateSession, onProgress: (String) -> Unit) {
        onProgress(FINISH_MESSAGE)
        localPipelineScheduler.cancelAllLocalWork()
        syncEngine.runExclusive {
            database.withTransaction {
                database.pendingTranslationDao().clear()
                database.localLookupDedupeDao().clear()
                clearOutbox()
                database.syncStateDao().clearCursor()
            }
            withContext(NonCancellable) {
                authStore.enterServerMode(session.serverUrl, session.authToken, session.username)
            }
        }
        startServerSync()
    }

    private suspend fun startServerSync() {
        syncWorkScheduler.schedulePeriodicSync()
        syncEngine.sync()
    }

    private suspend fun clearOutbox() {
        val ids = database.outboxDao().getAll().map { it.id }
        if (ids.isNotEmpty()) database.outboxDao().deleteByIds(ids)
    }

    private data class VocabUpload(val accepted: Int, val failed: Boolean)

    private companion object {
        const val VOCAB_MESSAGE = "Uploading vocabulary..."
        const val SETTINGS_MESSAGE = "Uploading settings..."
        const val FINISH_MESSAGE = "Finishing the switch..."
        const val FRESH_MESSAGE = "Removing local data..."
    }
}

/**
 * Rebuilds a saved entry as idempotent lookup events.
 *
 * Ids are derived from the entry key and the event index, and positions are
 * spread by the key, so a repeated migration is ignored by the server instead
 * of inflating the count. The newest event carries the latest translation and
 * context; every event carries one of the surface forms.
 */
internal fun buildMigrationLookupEvents(entry: VocabEntryEntity): List<LookupEvent> {
    val count = entry.count.coerceAtLeast(0)
    if (count == 0) return emptyList()
    if (entry.kind != LookupKind.WORD && entry.kind != LookupKind.PHRASE) return emptyList()
    if (utf8Length(entry.entryKey) > MAX_ENTRY_KEY_BYTES) return emptyList()
    val forms = entry.surfaceForms.filter { it.isNotBlank() }
    val articleId = capBytes(entry.latestArticleId, MAX_ARTICLE_ID_BYTES)
    val articleTitle = capBytes(entry.latestArticleTitle, MAX_TITLE_BYTES)
    val lemma = capBytes(entry.lemma, MAX_LEMMA_BYTES)
    val firstSeen = timestampOf(entry.firstSeen, entry.updatedAt)
    val lastSeen = timestampOf(entry.lastSeen, firstSeen)
    val base = entry.entryKey.hashCode() and SPAN_MASK
    return (0 until count).map { index ->
        val latest = index == count - 1
        val surface = capBytes(if (forms.isEmpty()) entry.lemma else forms[index % forms.size], MAX_SURFACE_BYTES)
        val spanStart = base + index
        LookupEvent(
            id = "mig-" + UUID.nameUUIDFromBytes("${entry.entryKey}#$index".toByteArray(Charsets.UTF_8)),
            entryKey = entry.entryKey,
            kind = entry.kind,
            articleId = articleId,
            articleTitle = articleTitle,
            spanStart = spanStart,
            spanEnd = spanStart + surface.length,
            surface = surface,
            lemma = lemma,
            translation = if (latest) capBytes(entry.latestTranslation, MAX_TRANSLATION_BYTES) else "",
            cefrLevel = if (latest) entry.latestCefrLevel else null,
            phraseType = if (latest) entry.latestPhraseType else null,
            context = if (latest) capBytes(entry.latestContext, MAX_CONTEXT_BYTES) else "",
            source = if (entry.latestSource == LookupSource.MANUAL) LookupSource.MANUAL else LookupSource.TAP,
            occurredAt = if (latest) lastSeen else firstSeen
        )
    }
}

/** Settings a standalone install can hand to the server. Model choice stays server-side. */
internal fun Settings.toMigrationPatch(): SettingsPatch = SettingsPatch(
    cefrLevel = cefrLevel,
    targetLanguage = targetLanguage,
    minDifficultyToHighlight = minDifficultyToHighlight,
    markdownWarnThreshold = markdownWarnThreshold,
    enrichmentPrompt = enrichmentPrompt,
    summaryPrompt = summaryPrompt,
    normalizePrompt = normalizePrompt,
    translatePrompt = translatePrompt,
    chatPrompt = chatPrompt,
    botWallSignatures = botWallSignatures,
    chunkTokens = chunkTokens,
    fontSize = fontSize,
    lineHeight = lineHeight,
    vocabAssist = vocabAssist,
    skipSummary = skipSummary
)

private fun timestampOf(value: String, fallback: String): String =
    value.ifBlank { fallback.ifBlank { nowIsoTimestamp() } }

private fun utf8Length(text: String): Int = text.toByteArray(Charsets.UTF_8).size

/** Cuts [text] to at most [maxBytes] UTF-8 bytes without splitting a code point. */
private fun capBytes(text: String, maxBytes: Int): String {
    if (utf8Length(text) <= maxBytes) return text
    var bytes = 0
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        val size = when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }
        if (bytes + size > maxBytes) break
        bytes += size
        index += Character.charCount(codePoint)
    }
    return text.substring(0, index)
}

private const val MAX_ENTRY_KEY_BYTES = 300
private const val MAX_ARTICLE_ID_BYTES = 100
private const val MAX_TITLE_BYTES = 500
private const val MAX_SURFACE_BYTES = 200
private const val MAX_LEMMA_BYTES = 200
private const val MAX_TRANSLATION_BYTES = 500
private const val MAX_CONTEXT_BYTES = 500
private const val SPAN_MASK = 0x1FFFFFFF

/**
 * Largest import body the transport accepts, with headroom under the 4 MiB
 * request cap: a larger article is left to the server ingestion path.
 */
private const val MAX_IMPORT_BODY_BYTES = 3 * 1024 * 1024

private const val HTTP_OK = 200
private const val HTTP_CREATED = 201
private const val HTTP_NOT_FOUND = 404
private const val HTTP_METHOD_NOT_ALLOWED = 405
private const val HTTP_TOO_LARGE = 413
