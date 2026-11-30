@file:Suppress("TooManyFunctions")

package ru.tinyops.deepreader.data.repo

import androidx.room.withTransaction
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import ru.tinyops.deepreader.core.enrich.ChatPromptBuilder
import ru.tinyops.deepreader.core.enrich.ChatPromptInput
import ru.tinyops.deepreader.core.ingest.UlidGenerator
import ru.tinyops.deepreader.core.model.ArticleChat
import ru.tinyops.deepreader.core.model.ChatAskRequest
import ru.tinyops.deepreader.core.model.ChatMessage
import ru.tinyops.deepreader.core.model.ChatRole
import ru.tinyops.deepreader.core.model.RequestLimits
import ru.tinyops.deepreader.core.model.SettingsDefaults
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.core.serialization.TimestampUtils
import ru.tinyops.deepreader.data.api.ApiError
import ru.tinyops.deepreader.data.db.ArticleChatEntity
import ru.tinyops.deepreader.data.db.DeepReaderDatabase
import ru.tinyops.deepreader.data.db.LocalPipelineMode
import ru.tinyops.deepreader.data.db.OutboxKind
import ru.tinyops.deepreader.data.db.OutboxPayload
import ru.tinyops.deepreader.data.db.toEntity
import ru.tinyops.deepreader.data.db.toModel
import ru.tinyops.deepreader.data.local.ChatCompletionsClient
import ru.tinyops.deepreader.data.prefs.EncryptedAuthStore
import ru.tinyops.deepreader.data.prefs.isLocalMode
import ru.tinyops.deepreader.di.ApiOkHttpClient

/**
 * Mode-aware Q&A repository for asking questions about an article and syncing
 * or clearing its conversation history.
 */
@Singleton
class ChatRepository @Inject constructor(
    private val database: DeepReaderDatabase,
    private val authStore: EncryptedAuthStore,
    private val settingsRepository: SettingsRepository,
    private val outboxWriter: OutboxWriter,
    private val localChatClient: ChatCompletionsClient,
    @ApiOkHttpClient apiClient: OkHttpClient
) {
    private val serverStreamClient: OkHttpClient = apiClient.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    fun observeMessages(articleId: String): Flow<List<ChatMessage>> =
        database.articleChatDao().observeById(articleId).map { it?.messages.orEmpty() }

    /**
     * Streams an answer for [question] (with optional [quote]), invoking [onDelta]
     * as chunks arrive, and persists the completed turn locally.
     */
    suspend fun askQuestion(
        articleId: String,
        question: String,
        quote: String? = null,
        onDelta: suspend (String) -> Unit
    ): ArticleChat {
        val trimmedQuestion = question.trim()
        val trimmedQuote = quote?.trim()?.takeIf { it.isNotEmpty() }
        val meta = database.articleMetaDao().getById(articleId)
        val local = authStore.isLocalMode() ||
            (meta != null && LocalPipelineMode.isSet(meta.localPipeline))
        return if (local) {
            askInLocalMode(articleId, trimmedQuestion, trimmedQuote, onDelta)
        } else {
            askInServerMode(articleId, trimmedQuestion, trimmedQuote, onDelta)
        }
    }

    /** Clears the article's Q&A conversation locally and queues LWW sync in server mode. */
    suspend fun clearChat(articleId: String) {
        val meta = database.articleMetaDao().getById(articleId)
        val localMode = authStore.isLocalMode() ||
            (meta != null && LocalPipelineMode.isSet(meta.localPipeline))
        database.withTransaction {
            val existing = database.articleChatDao().getById(articleId)
            val stamp = monotonicTimestamp(existing?.updatedAt)
            val cleared = ArticleChat(
                articleId = articleId,
                messages = emptyList(),
                updatedAt = stamp
            )
            database.articleChatDao().upsert(cleared.toEntity())
            if (!localMode) {
                outboxWriter.insertOnly(OutboxKind.CHAT, OutboxPayload.ChatState.from(cleared))
            }
        }
        if (!localMode) {
            outboxWriter.scheduleDrain()
        }
    }

    private suspend fun askInLocalMode(
        articleId: String,
        question: String,
        quote: String?,
        onDelta: suspend (String) -> Unit
    ): ArticleChat {
        val payload = checkNotNull(database.articlePayloadDao().getById(articleId)) {
            "Article content is not available yet."
        }
        check(payload.originalText.isNotBlank()) { "Article content is not available yet." }
        val existing = database.articleChatDao().getById(articleId)
        val settings = settingsRepository.current() ?: SettingsDefaults.defaultSettings()
        val askedAt = Instant.now().toString()
        val turns = ChatPromptBuilder.buildMessages(
            input = ChatPromptInput(
                title = payload.title,
                author = payload.author,
                summary = payload.summary,
                articleText = payload.originalText,
                history = existing?.messages.orEmpty(),
                question = question,
                quote = quote.orEmpty()
            ),
            settings = settings
        )
        val completion = localChatClient.streamChat(turns, settings, onDelta)
        val finalAnswer = completion.value.trim().take(RequestLimits.MAX_CHAT_MESSAGE_CONTENT_LEN)
        check(finalAnswer.isNotEmpty()) { "The model returned an empty answer; try again." }
        return persistLocalTurn(articleId, question, quote, askedAt, finalAnswer, completion.model)
    }

    @Suppress("LongParameterList")
    private suspend fun persistLocalTurn(
        articleId: String,
        question: String,
        quote: String?,
        askedAt: String,
        answer: String,
        model: String
    ): ArticleChat = database.withTransaction {
        val latest = database.articleChatDao().getById(articleId)
        val stamp = monotonicTimestamp(latest?.updatedAt)
        val userMsg = ChatMessage(
            id = UlidGenerator.next(),
            role = ChatRole.USER,
            content = question,
            quote = quote.orEmpty(),
            createdAt = askedAt
        )
        val assistantMsg = ChatMessage(
            id = UlidGenerator.next(),
            role = ChatRole.ASSISTANT,
            content = answer,
            model = model,
            createdAt = stamp
        )
        val merged = (latest?.messages.orEmpty() + userMsg + assistantMsg)
            .takeLast(RequestLimits.MAX_STORED_CHAT_MESSAGES)
        val entity = ArticleChatEntity(
            articleId = articleId,
            messages = merged,
            updatedAt = stamp
        )
        database.articleChatDao().upsert(entity)
        entity.toModel()
    }

    private suspend fun askInServerMode(
        articleId: String,
        question: String,
        quote: String?,
        onDelta: suspend (String) -> Unit
    ): ArticleChat = withContext(Dispatchers.IO) {
        val bodyJson = DeepReaderJson.encodeToString(
            ChatAskRequest.serializer(),
            ChatAskRequest(question = question, quote = quote)
        )
        val request = Request.Builder()
            .url("http://localhost/api/articles/$articleId/chat")
            .header("Accept", "text/event-stream")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val call = serverStreamClient.newCall(request)
        var completed = false
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!completed) call.cancel()
            }
        }
        try {
            val response = try {
                call.execute()
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                throw ApiError.OfflineError(error)
            }
            val result = response.use { readServerSseStream(it, onDelta) }
            completed = true
            result
        } finally {
            cancelWatcher.cancel()
        }
    }

    private suspend fun readServerSseStream(response: Response, onDelta: suspend (String) -> Unit): ArticleChat {
        if (!response.isSuccessful) {
            throw classifyServerError(response)
        }
        val doneChat = response.body?.source()?.let { consumeSseFrames(it, onDelta) }
            ?: throw ApiError.ServerError(response.code, "stream ended without completion frame")
        database.articleChatDao().upsert(doneChat.toEntity())
        return doneChat
    }

    private suspend fun classifyServerError(response: Response): ApiError {
        val errorBody = response.body?.let { runCatching { it.string() }.getOrDefault("") }.orEmpty()
        return when {
            response.code == HTTP_UNAUTHORIZED -> {
                authStore.clearSession()
                ApiError.UnauthorizedError(errorBody)
            }
            response.code == HTTP_TOO_MANY_REQUESTS -> {
                val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                ApiError.RateLimitedError(retryAfter, errorBody)
            }
            response.code < HTTP_INTERNAL_ERROR -> ApiError.ClientError(response.code, errorBody)
            else -> ApiError.ServerError(response.code, errorBody)
        }
    }

    private suspend fun consumeSseFrames(source: BufferedSource, onDelta: suspend (String) -> Unit): ArticleChat? =
        try {
            drainSseFrames(source, onDelta)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            throw ApiError.OfflineError(error)
        }

    private suspend fun drainSseFrames(source: BufferedSource, onDelta: suspend (String) -> Unit): ArticleChat? {
        var eventName = "message"
        val dataLines = ArrayList<String>()
        var completedChat: ArticleChat? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) {
                val raw = dataLines.joinToString("\n")
                dataLines.clear()
                applyServerFrame(eventName, raw, onDelta)?.let { completedChat = it }
                eventName = "message"
            } else if (line.startsWith("event:")) {
                eventName = line.removePrefix("event:").trim()
            } else if (line.startsWith("data:")) {
                dataLines += line.removePrefix("data:").trimStart()
            }
        }
        val trailing = dataLines.joinToString("\n")
        applyServerFrame(eventName, trailing, onDelta)?.let { completedChat = it }
        return completedChat
    }

    private suspend fun applyServerFrame(
        eventName: String,
        raw: String,
        onDelta: suspend (String) -> Unit
    ): ArticleChat? {
        if (raw.isEmpty()) return null
        return when (eventName) {
            "delta" -> {
                val event = decodeFrame<ServerDeltaFrame>(raw)
                if (event.delta.isNotEmpty()) onDelta(event.delta)
                null
            }
            "done" -> decodeFrame<ServerDoneFrame>(raw).chat
            "error" -> {
                val message = runCatching { decodeFrame<ServerErrorFrame>(raw).error }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: "The model stream was interrupted; try again."
                throw ApiError.ServerError(HTTP_BAD_GATEWAY, message)
            }
            else -> null
        }
    }

    private inline fun <reified T> decodeFrame(raw: String): T = try {
        DeepReaderJson.decodeFromString<T>(raw)
    } catch (error: SerializationException) {
        throw ApiError.ServerError(HTTP_BAD_GATEWAY, "unreadable stream event", error)
    }

    private fun monotonicTimestamp(existingIso: String?): String {
        val now = Instant.now()
        val minInstant = TimestampUtils.parseOrNull(existingIso)?.plusSeconds(1)
        val chosen = if (minInstant != null && minInstant.isAfter(now)) minInstant else now
        return chosen.toString()
    }
}

@Serializable
private data class ServerDeltaFrame(val delta: String = "")

@Serializable
private data class ServerDoneFrame(val chat: ArticleChat)

@Serializable
private data class ServerErrorFrame(val error: String = "")

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private const val STREAM_READ_TIMEOUT_SECONDS = 120L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_INTERNAL_ERROR = 500
private const val HTTP_BAD_GATEWAY = 502
