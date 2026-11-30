package ru.tinyops.deepreader.data.local

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Token counts a provider reports for one completion. */
data class ChatUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0
)

/** One message of the Chat Completions wire format. */
@Serializable
internal data class ChatMessageDto(val role: String, val content: String)

/** The response format requested for a completion. */
@Serializable
internal data class ResponseFormatDto(
    val type: String,
    @SerialName("json_schema") val jsonSchema: JsonSchemaDto? = null
)

/** A strict JSON Schema attached to a json_schema response format. */
@Serializable
internal data class JsonSchemaDto(
    val name: String,
    val schema: JsonObject,
    val strict: Boolean
)

/** A Chat Completions request body. */
@Serializable
internal data class ChatRequestDto(
    val model: String,
    val messages: List<ChatMessageDto>,
    @SerialName("response_format") val responseFormat: ResponseFormatDto? = null,
    val stream: Boolean? = null,
    val temperature: Double? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null
)

/** One streamed SSE chunk of a Chat Completions response. */
@Serializable
internal data class ChatStreamChunkDto(
    val choices: List<ChatStreamChoiceDto> = emptyList(),
    val usage: ChatUsageDto? = null,
    val error: ChatStreamErrorDto? = null
)

@Serializable
internal data class ChatStreamChoiceDto(
    val delta: ChatStreamDeltaDto? = null,
    val message: ChatStreamDeltaDto? = null
)

@Serializable
internal data class ChatStreamDeltaDto(
    val content: String? = null
)

@Serializable
internal data class ChatStreamErrorDto(
    val message: String = ""
)

/** A Chat Completions response body. */
@Serializable
internal data class ChatResponseDto(
    val choices: List<ChatChoiceDto> = emptyList(),
    val usage: ChatUsageDto? = null
)

/** One choice of a Chat Completions response. */
@Serializable
internal data class ChatChoiceDto(val message: ChatMessageDto)

/** Provider usage block of a Chat Completions response. */
@Serializable
internal data class ChatUsageDto(
    @SerialName("prompt_tokens") val promptTokens: Int = 0,
    @SerialName("completion_tokens") val completionTokens: Int = 0,
    @SerialName("total_tokens") val totalTokens: Int = 0
) {
    fun toUsage(): ChatUsage = ChatUsage(promptTokens, completionTokens, totalTokens)
}

/** The summary answer of the summary call. */
@Serializable
internal data class SummaryAnswerDto(val summary: String = "")

/** The term answer of the translation call, before validation. */
@Serializable
internal data class TranslateAnswerDto(
    val translation: String = "",
    @SerialName("cefr_level") val cefrLevel: String? = null,
    @SerialName("phrase_type") val phraseType: String? = null
)
