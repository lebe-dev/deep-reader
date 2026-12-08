package ru.tinyops.deepreader.data.local

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import ru.tinyops.deepreader.core.enrich.ChatPromptTurn
import ru.tinyops.deepreader.core.enrich.Prompt
import ru.tinyops.deepreader.core.enrich.PromptBuilder
import ru.tinyops.deepreader.core.enrich.TokenSpan
import ru.tinyops.deepreader.core.enrich.applyNormalized
import ru.tinyops.deepreader.core.model.Enrichment
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.di.PlainOkHttpClient

/** A decoded answer together with the provider usage and the model that produced it. */
data class CompletionResult<T>(val value: T, val usage: ChatUsage, val model: String)

internal fun modelSupportsTemperature(modelId: String): Boolean {
    val normalized = modelId.trim().lowercase().substringAfterLast('/')
    return listOf("gpt-5", "gpt-6", "o1", "o3", "o4").none { family ->
        normalized == family || normalized.startsWith("$family-")
    }
}

/**
 * Failure of one completion.
 *
 * [retryable] tells the caller whether re-sending the same request can succeed:
 * transport faults, rate limits, server errors, and empty or truncated answers
 * are retryable, while a rejected request or a malformed answer is not.
 */
sealed class ChatError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Whether re-sending the same request can succeed. */
    abstract val retryable: Boolean

    /** No usable provider profile is configured. */
    class NoActiveProviderError : ChatError("No active provider is configured") {
        override val retryable: Boolean get() = false
    }

    /** The provider answered with a non-2xx status; [body] is capped for inspection. */
    class ApiError(val statusCode: Int, val body: String) :
        ChatError("Provider returned HTTP $statusCode: $body") {
        override val retryable: Boolean get() = statusCode == 429 || statusCode >= 500
    }

    /** The HTTP exchange itself failed, so no status was produced. */
    class TransportError(cause: Throwable) : ChatError("Provider request failed", cause) {
        override val retryable: Boolean get() = true
    }

    /**
     * A 2xx answer that could not be decoded. [transient] is set when the answer
     * was empty or truncated, which a re-send commonly fixes; a malformed but
     * complete answer stays permanent.
     */
    class DecodeError(
        val raw: String,
        message: String,
        val transient: Boolean,
        cause: Throwable? = null
    ) : ChatError(message, cause) {
        override val retryable: Boolean get() = transient
    }
}

/**
 * Direct OpenAI-compatible chat completions client for standalone mode.
 *
 * The active profile and its key are resolved on every call, so a profile
 * edited in Settings takes effect on the next request without a restart. A
 * blank key sends no Authorization header, which keyless local servers such as
 * Ollama or vLLM expect.
 *
 * The client reproduces the compatibility layer of the server-side client: one
 * retry with `json_object` when the provider rejects a `json_schema` response
 * format, and one retry without `temperature` or `reasoning_effort` when the
 * model rejects that optional field. Those decisions are remembered in memory
 * per base URL and model, so later calls omit the field up front.
 */
@Suppress("TooManyFunctions")
@Singleton
class ChatCompletionsClient @Inject constructor(
    private val providers: LocalLlmProviderStore,
    private val prefs: DevicePrefsStore,
    @PlainOkHttpClient client: OkHttpClient,
    private val json: Json
) {
    private val httpClient = client
    private val streamClient = client.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
    private val clients = ConcurrentHashMap<Int, OkHttpClient>()
    private val noTemperatureModels = ConcurrentHashMap.newKeySet<String>()
    private val noReasoningModels = ConcurrentHashMap.newKeySet<String>()

    /**
     * Annotates the uncovered token ranges of one article.
     *
     * Only the tokens inside [spans] are sent, and their indices stay the
     * original ones, so the answer lines up with the full token stream.
     */
    suspend fun enrichSpans(
        title: String,
        summary: String,
        tokens: List<Token>,
        spans: List<TokenSpan>,
        settings: Settings,
        knownTerms: List<String> = emptyList(),
        enrichmentVersion: Int = PipelineDefaults.ENRICHMENT_VERSION
    ): CompletionResult<Enrichment> {
        val prompt = PromptBuilder.buildEnrichSpansPrompt(
            title = title,
            summary = summary,
            articleTokens = tokens,
            spans = spans,
            settings = settings,
            enrichmentVersion = enrichmentVersion,
            knownTerms = knownTerms
        )
        val completion = complete(
            messages = prompt.toMessages(),
            schema = JsonSchema("enrichment", PromptBuilder.enrichmentSchema),
            settings = settings
        )
        val enrichment = decode(completion, "enrichment") {
            json.decodeFromString(Enrichment.serializer(), it)
        }
        return CompletionResult(enrichment, completion.usage, completion.model)
    }

    /** Produces the short abstract used as context for per-chunk enrichment. */
    suspend fun summarize(title: String, originalText: String, settings: Settings): CompletionResult<String> {
        val prompt = PromptBuilder.buildSummaryPrompt(title, originalText, settings)
        val completion = complete(
            messages = prompt.toMessages(),
            schema = JsonSchema("summary", PromptBuilder.summarySchema),
            settings = settings
        )
        val answer = decode(completion, "summary") { json.decodeFromString(SummaryAnswerDto.serializer(), it) }
        return CompletionResult(answer.summary.trim(), completion.usage, completion.model)
    }

    /**
     * Removes navigation and boilerplate from an extracted body.
     *
     * The fail-open guard returns the original text when the model answers
     * nothing or deletes too much, so a bad pass cannot destroy the article.
     */
    suspend fun normalize(title: String, text: String, settings: Settings): CompletionResult<String> {
        val prompt = PromptBuilder.buildNormalizePrompt(title, text, settings)
        val completion = complete(
            messages = prompt.toMessages(),
            schema = null,
            settings = settings,
            temperature = NORMALIZE_TEMPERATURE
        )
        val cleaned = applyNormalized(text, completion.content).text
        return CompletionResult(cleaned, completion.usage, completion.model)
    }

    /** Produces one contextual translation for a word or phrase saved from the reader. */
    suspend fun translate(request: TranslateRequest, settings: Settings): CompletionResult<TranslateResponse> {
        val prompt = PromptBuilder.buildTranslatePrompt(request, settings)
        val completion = complete(
            messages = prompt.toMessages(),
            schema = JsonSchema("translation", PromptBuilder.translateSchema),
            settings = settings
        )
        val answer = decode(completion, "translation") {
            json.decodeFromString(TranslateAnswerDto.serializer(), it)
        }
        val raw = TranslateResponse(
            translation = answer.translation,
            cefrLevel = answer.cefrLevel,
            phraseType = answer.phraseType
        )
        val sanitized = PromptBuilder.sanitizeTranslation(raw, request.kind)
            ?: throw ChatError.DecodeError(
                errorSnippet(completion.content),
                "Provider returned an empty translation",
                transient = true
            )
        return CompletionResult(sanitized, completion.usage, completion.model)
    }

    /**
     * Sends a minimal completion to [providerId] and returns the model that
     * answered, so Settings can verify a profile before processing starts.
     */
    suspend fun testConnection(providerId: String): String {
        val connection = requireConnection(providerId)
        val request = ChatRequestDto(
            model = connection.model,
            messages = listOf(ChatMessageDto(role = "user", content = CONNECTION_TEST_PROMPT))
        )
        return chat(connection, request, timeoutSeconds()).model
    }

    /**
     * Streams a multi-turn Q&A completion in standalone mode, invoking [onDelta]
     * for each text fragment as it arrives.
     */
    suspend fun streamChat(
        turns: List<ChatPromptTurn>,
        settings: Settings,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> {
        val connection = requireConnection(null)
        val model = connection.model.ifBlank { settings.llmModel }
        if (model.isBlank()) throw ChatError.NoActiveProviderError()
        val request = ChatRequestDto(
            model = model,
            messages = turns.map { ChatMessageDto(role = it.role, content = it.content) },
            stream = true,
            temperature = CHAT_TEMPERATURE.takeUnless {
                !modelSupportsTemperature(model) || isTemperatureUnsupported(connection, model)
            }
        )
        return streamWithFieldRetries(connection, request, onDelta)
    }

    // ---------------------------------------------------------------------
    // Request pipeline
    // ---------------------------------------------------------------------

    private suspend fun complete(
        messages: List<ChatMessageDto>,
        schema: JsonSchema?,
        settings: Settings,
        temperature: Double = DEFAULT_TEMPERATURE
    ): ChatCompletion {
        val connection = requireConnection(null)
        val timeout = timeoutSeconds()
        val request = ChatRequestDto(
            model = connection.model.ifBlank { settings.llmModel },
            messages = messages,
            responseFormat = schema?.let { responseFormat(it, connection.forceJsonObject) },
            temperature = temperature
        )
        return try {
            chat(connection, request, timeout)
        } catch (error: ChatError.ApiError) {
            val retry = schemaObjectRetry(connection, request, schema, error) ?: throw error
            try {
                chat(connection, retry, timeout)
            } catch (retryError: ChatError.ApiError) {
                retryError.addSuppressed(error)
                throw retryError
            }
        }
    }

    /**
     * Sends one request, recovering from a provider that rejects an optional
     * field, and memoizing each decision for the connection.
     *
     * reasoning_effort may be rejected when the model does not support
     * reasoning or names its levels differently; temperature may be rejected
     * when the model accepts only its built-in default.
     */
    private suspend fun chat(
        connection: ProviderConnection,
        request: ChatRequestDto,
        timeoutSeconds: Int
    ): ChatCompletion {
        val requestedReasoning = request.reasoningEffort
            ?: connection.reasoningEffort.takeIf { it.isNotBlank() }
        var prepared = request.copy(
            reasoningEffort = requestedReasoning?.takeUnless {
                isReasoningUnsupported(connection, request.model)
            },
            temperature = request.temperature.takeUnless {
                !modelSupportsTemperature(request.model) || isTemperatureUnsupported(connection, request.model)
            }
        )
        while (true) {
            try {
                return post(connection, prepared, timeoutSeconds)
            } catch (error: ChatError.ApiError) {
                prepared = withoutRejectedField(connection, prepared, error) ?: throw error
            }
        }
    }

    /**
     * Drops the optional request field the provider rejected and returns the
     * retry request, or null when the rejection is not about one of them.
     */
    private fun withoutRejectedField(
        connection: ProviderConnection,
        request: ChatRequestDto,
        error: ChatError.ApiError
    ): ChatRequestDto? {
        if (request.reasoningEffort != null && isReasoningRejection(error)) {
            markReasoningUnsupported(connection, request.model)
            return request.copy(reasoningEffort = null)
        }
        if (request.temperature != null && isTemperatureRejection(error)) {
            markTemperatureUnsupported(connection, request.model)
            return request.copy(temperature = null)
        }
        return null
    }

    private fun schemaObjectRetry(
        connection: ProviderConnection,
        request: ChatRequestDto,
        schema: JsonSchema?,
        error: ChatError.ApiError
    ): ChatRequestDto? {
        if (schema == null || connection.forceJsonObject) return null
        if (request.responseFormat?.type != JSON_SCHEMA_FORMAT) return null
        if (!isSchemaUnsupported(error)) return null
        return request.copy(responseFormat = ResponseFormatDto(type = JSON_OBJECT_FORMAT))
    }

    private suspend fun post(
        connection: ProviderConnection,
        request: ChatRequestDto,
        timeoutSeconds: Int
    ): ChatCompletion = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(ChatRequestDto.serializer(), request)
            .toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(connection.chatCompletionsUrl())
            .header("Accept", "application/json")
            .post(payload)
        connection.apiKey?.takeIf { it.isNotBlank() }?.let { key ->
            builder.header("Authorization", "Bearer $key")
        }
        val response = try {
            clientFor(timeoutSeconds).newCall(builder.build()).execute()
        } catch (error: IOException) {
            throw ChatError.TransportError(error)
        }
        response.use { readCompletion(it, request.model) }
    }

    private fun readCompletion(response: Response, model: String): ChatCompletion {
        val bytes = readResponseBytes(response)
        if (response.code !in 200..299) {
            throw ChatError.ApiError(response.code, errorSnippet(bytes))
        }
        return decodeCompletion(bytes, model)
    }

    private fun readResponseBytes(response: Response): ByteArray = response.body?.readLimited(MAX_RESPONSE_BYTES)
        ?: throw ChatError.DecodeError(
            raw = "",
            message = "Provider response exceeds $MAX_RESPONSE_BYTES bytes",
            transient = true
        )

    private fun decodeCompletion(bytes: ByteArray, model: String): ChatCompletion {
        val text = bytes.decodeToString()
        val decoded = try {
            json.decodeFromString(ChatResponseDto.serializer(), text)
        } catch (error: SerializationException) {
            throw ChatError.DecodeError(
                raw = errorSnippet(text),
                message = "Provider response could not be decoded",
                transient = true,
                cause = error
            )
        }
        val choice = decoded.choices.firstOrNull()
            ?: throw ChatError.DecodeError(errorSnippet(text), "Provider response contains no choices", true)
        return ChatCompletion(
            content = choice.message.content,
            usage = decoded.usage?.toUsage() ?: ChatUsage(),
            model = model
        )
    }

    private inline fun <T> decode(completion: ChatCompletion, what: String, decode: (String) -> T): T = try {
        decode(completion.content)
    } catch (error: SerializationException) {
        throw ChatError.DecodeError(
            raw = errorSnippet(completion.content),
            message = "$what answer could not be decoded",
            transient = completion.content.isBlank(),
            cause = error
        )
    }

    // ---------------------------------------------------------------------
    // Connection resolution and compatibility checks
    // ---------------------------------------------------------------------

    private suspend fun requireConnection(providerId: String?): ProviderConnection {
        val profile = when (providerId) {
            null -> providers.activeProvider()
            else -> providers.providerWithKey(providerId)
        } ?: throw ChatError.NoActiveProviderError()
        val baseUrl = profile.provider.baseUrl.trim().trimEnd('/')
        if (baseUrl.isEmpty()) throw ChatError.NoActiveProviderError()
        return ProviderConnection(
            baseUrl = baseUrl,
            model = profile.provider.model.trim(),
            apiKey = profile.apiKey,
            forceJsonObject = profile.provider.forceJsonObject,
            reasoningEffort = profile.provider.reasoningEffort
        )
    }

    private suspend fun timeoutSeconds(): Int =
        prefs.current().localRequestTimeoutSeconds.coerceAtLeast(MIN_TIMEOUT_SECONDS)

    private fun clientFor(timeoutSeconds: Int): OkHttpClient = clients.getOrPut(timeoutSeconds) {
        httpClient.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()
    }

    private fun responseFormat(schema: JsonSchema, forceJsonObject: Boolean): ResponseFormatDto {
        if (forceJsonObject) return ResponseFormatDto(type = JSON_OBJECT_FORMAT)
        return ResponseFormatDto(
            type = JSON_SCHEMA_FORMAT,
            jsonSchema = JsonSchemaDto(name = schema.name, schema = schema.schema, strict = true)
        )
    }

    /**
     * Detects a provider that rejected the json_schema response format: a 400
     * naming the format, or a 404 reporting no eligible endpoint.
     */
    private fun isSchemaUnsupported(error: ChatError.ApiError): Boolean {
        if (isTemperatureRejection(error)) return false
        val body = error.body.lowercase()
        return when (error.statusCode) {
            400 -> body.contains("json_schema") || body.contains("response_format") || body.contains("unsupported")
            404 -> body.contains("no endpoints")
            else -> false
        }
    }

    /** Detects a 4xx body that rejects the temperature value itself. */
    private fun isTemperatureRejection(error: ChatError.ApiError): Boolean {
        if (error.statusCode != 400 && error.statusCode != 422) return false
        val body = error.body.lowercase()
        if (!body.contains("temperature")) return false
        return body.contains("unsupported") || body.contains("not support") || body.contains("invalid")
    }

    private fun isTemperatureUnsupported(connection: ProviderConnection, model: String): Boolean =
        noTemperatureModels.contains(capabilityKey(connection, model))

    private fun markTemperatureUnsupported(connection: ProviderConnection, model: String) {
        noTemperatureModels.add(capabilityKey(connection, model))
    }

    private fun isReasoningUnsupported(connection: ProviderConnection, model: String): Boolean =
        noReasoningModels.contains(capabilityKey(connection, model))

    private fun markReasoningUnsupported(connection: ProviderConnection, model: String) {
        noReasoningModels.add(capabilityKey(connection, model))
    }

    private fun capabilityKey(connection: ProviderConnection, model: String): String =
        connection.baseUrl + "\u0000" + model

    /** Detects a 4xx body that rejects the reasoning_effort value itself. */
    private fun isReasoningRejection(error: ChatError.ApiError): Boolean {
        if (error.statusCode != 400 && error.statusCode != 422) return false
        val body = error.body.lowercase()
        if (!body.contains("reasoning")) return false
        return body.contains("unsupported") ||
            body.contains("not support") ||
            body.contains("invalid") ||
            body.contains("unknown") ||
            body.contains("unrecognized") ||
            body.contains("not recognized") ||
            body.contains("not permitted")
    }

    private suspend fun streamWithFieldRetries(
        connection: ProviderConnection,
        request: ChatRequestDto,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> {
        val requestedReasoning = request.reasoningEffort
            ?: connection.reasoningEffort.takeIf { it.isNotBlank() }
        var prepared = request.copy(
            reasoningEffort = requestedReasoning.takeUnless {
                isReasoningUnsupported(connection, request.model)
            },
            temperature = request.temperature.takeUnless {
                !modelSupportsTemperature(request.model) || isTemperatureUnsupported(connection, request.model)
            }
        )
        while (true) {
            var emittedAny = false
            try {
                return executeStream(connection, prepared) { delta ->
                    emittedAny = true
                    onDelta(delta)
                }
            } catch (error: ChatError.ApiError) {
                if (emittedAny) throw error
                prepared = withoutRejectedField(connection, prepared, error) ?: throw error
            }
        }
    }

    private suspend fun executeStream(
        connection: ProviderConnection,
        request: ChatRequestDto,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(ChatRequestDto.serializer(), request)
            .toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(connection.chatCompletionsUrl())
            .header("Accept", "text/event-stream")
            .post(payload)
        connection.apiKey?.takeIf { it.isNotBlank() }?.let { key ->
            builder.header("Authorization", "Bearer $key")
        }
        val call = streamClient.newCall(builder.build())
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
                throw ChatError.TransportError(error)
            }
            val result = response.use { readStreamCompletion(it, request.model, onDelta) }
            completed = true
            result
        } finally {
            cancelWatcher.cancel()
        }
    }

    private suspend fun readStreamCompletion(
        response: Response,
        model: String,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> {
        if (response.code !in 200..299) {
            val bytes = response.body?.readLimited(MAX_RESPONSE_BYTES) ?: ByteArray(0)
            throw ChatError.ApiError(response.code, errorSnippet(bytes))
        }
        val contentType = response.header("Content-Type").orEmpty().lowercase()
        if ("application/json" in contentType) {
            val completion = decodeCompletion(readResponseBytes(response), model)
            if (completion.content.isNotEmpty()) onDelta(completion.content)
            return CompletionResult(completion.content, completion.usage, completion.model)
        }
        val source = response.body?.source()
            ?: throw ChatError.DecodeError("", "Empty stream body", transient = true)
        return consumeSseSource(source, model, onDelta)
    }

    private suspend fun consumeSseSource(
        source: BufferedSource,
        model: String,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> = try {
        drainSseSource(source, model, onDelta)
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        throw ChatError.TransportError(error)
    }

    private suspend fun drainSseSource(
        source: BufferedSource,
        model: String,
        onDelta: suspend (String) -> Unit
    ): CompletionResult<String> {
        val fullContent = StringBuilder()
        var usage = ChatUsage()
        var finished = false
        while (!finished) {
            currentCoroutineContext().ensureActive()
            val rawLine = source.readUtf8Line()
            val data = rawLine?.let(::extractSseData)
            if (rawLine == null || data == "[DONE]") {
                finished = true
            } else if (data != null) {
                val parsed = decodeStreamChunk(data)
                parsed.usage?.let { usage = it.toUsage() }
                val delta = parsed.choices.firstOrNull()?.let { it.delta?.content ?: it.message?.content }
                if (!delta.isNullOrEmpty()) {
                    fullContent.append(delta)
                    onDelta(delta)
                }
            }
        }
        return CompletionResult(fullContent.toString(), usage, model)
    }

    private fun extractSseData(rawLine: String): String? {
        val line = rawLine.trim()
        return if (line.startsWith("data:")) line.removePrefix("data:").trim() else null
    }

    private fun decodeStreamChunk(data: String): ChatStreamChunkDto {
        val chunk = try {
            json.decodeFromString(ChatStreamChunkDto.serializer(), data)
        } catch (error: SerializationException) {
            throw ChatError.DecodeError(
                raw = errorSnippet(data),
                message = "Stream chunk could not be decoded",
                transient = true,
                cause = error
            )
        }
        if (chunk.error != null && chunk.error.message.isNotBlank()) {
            throw ChatError.ApiError(502, chunk.error.message)
        }
        return chunk
    }
}

/** The resolved connection of one call. */
private data class ProviderConnection(
    val baseUrl: String,
    val model: String,
    val apiKey: String?,
    val forceJsonObject: Boolean,
    val reasoningEffort: String
) {
    fun chatCompletionsUrl(): String = "$baseUrl/chat/completions"
}

/** A named JSON Schema for a structured-output request. */
private data class JsonSchema(val name: String, val schema: JsonObject)

/** One raw completion answer. */
private data class ChatCompletion(val content: String, val usage: ChatUsage, val model: String)

private fun Prompt.toMessages(): List<ChatMessageDto> = listOf(
    ChatMessageDto(role = "system", content = system),
    ChatMessageDto(role = "user", content = user)
)

private const val DEFAULT_TEMPERATURE = 0.2

private const val CHAT_TEMPERATURE = 0.3

private const val STREAM_READ_TIMEOUT_SECONDS = 120L

private const val NORMALIZE_TEMPERATURE = 0.0

private const val CONNECTION_TEST_PROMPT = "Reply with OK."

private const val MIN_TIMEOUT_SECONDS = 5

private const val JSON_SCHEMA_FORMAT = "json_schema"

private const val JSON_OBJECT_FORMAT = "json_object"

private const val MAX_RESPONSE_BYTES: Long = 16L * 1024 * 1024
